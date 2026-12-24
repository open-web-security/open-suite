package opensuite.ui;

import opensuite.core.SuiteContext;
import opensuite.core.ToolModule;
import javax.swing.SwingUtilities;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Registers every tool with the suite shell, in tab order. */
public final class Bootstrap {
    private Bootstrap() {}

    /** Registers every tool with the suite shell, in tab order, and returns the loader that runs extensions loaded at run time. */
    public static opensuite.extensions.ExtensionLoader registerTools(SuiteContext ctx, SuiteFrame frame, Path home) throws Exception {
        // Extensions loaded at run time come and go after the window is built; their loader is made here so it lives as long as the shell,
        // and keeps its list under the home folder so the extensions load again next time.
        opensuite.extensions.ExtensionLoader extensions =
                new opensuite.extensions.ExtensionLoader(ctx, frame, home.resolve("extensions.tsv"));

        for (ToolModule m : builtInTools(ctx, extensions)) frame.register(m);

        registerEngagementActions(ctx);
        return extensions;
    }

    /** The tools the suite is made of, in the order of their tabs. WebSockets lives under Proxy; session handling is a window from the menu. */
    private static List<ToolModule> builtInTools(SuiteContext ctx, opensuite.extensions.ExtensionLoader extensions) {
        List<ToolModule> tools = new ArrayList<>(List.of(
                new opensuite.dashboard.DashboardTool(),
                new opensuite.target.TargetTool(),
                new opensuite.proxy.ProxyTool(),
                new opensuite.scanner.ScannerTool(),
                new opensuite.intruder.IntruderTool(ctx),
                new opensuite.repeater.RepeaterTool(),
                new opensuite.collaborator.CollaboratorTool(),
                new opensuite.sequencer.SequencerTool(),
                new opensuite.decoder.DecoderTool(),
                new opensuite.comparer.ComparerTool(),
                new opensuite.logger.LoggerTool(),
                new opensuite.organizer.OrganizerTool(),
                new opensuite.mcp.AgentsTool(),
                new opensuite.locator.LocatorTool()));
        if (extensions != null) tools.add(new opensuite.extensions.ExtensionsTool(extensions));
        tools.add(new opensuite.discover.DiscoverTool());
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
     * plus the session-macro recorder, all surfaced through the "send to ..."
     * context menu rather than as main tabs.
     */
    private static void registerEngagementActions(SuiteContext ctx) {
        // Registered in the order the submenu lists them.
        ctx.registerSink("find references", (svc, req, resp, cap) -> SwingUtilities.invokeLater(() ->
                new opensuite.engagement.FindWindow(ctx, opensuite.engagement.FindWindow.Kind.REFERENCES, svc, req).setVisible(true)));
        ctx.registerSink("find comments", (svc, req, resp, cap) -> SwingUtilities.invokeLater(() ->
                new opensuite.engagement.FindWindow(ctx, opensuite.engagement.FindWindow.Kind.COMMENTS, svc, req).setVisible(true)));
        ctx.registerSink("find scripts", (svc, req, resp, cap) -> SwingUtilities.invokeLater(() ->
                new opensuite.engagement.FindWindow(ctx, opensuite.engagement.FindWindow.Kind.SCRIPTS, svc, req).setVisible(true)));
        ctx.registerSink("analyse target", (svc, req, resp, cap) -> SwingUtilities.invokeLater(() ->
                new opensuite.engagement.AnalysisWindow(ctx, svc, req).setVisible(true)));
        ctx.registerSink("compare site maps", (svc, req, resp, cap) -> SwingUtilities.invokeLater(() ->
                new opensuite.engagement.CompareSiteMapsWindow(ctx, svc, req).setVisible(true)));
        ctx.registerSink("CSRF PoC", (svc, req, resp, cap) ->
                SwingUtilities.invokeLater(() -> new opensuite.csrf.CsrfWindow(ctx, svc, req).setVisible(true)));
        ctx.registerSink("clickjacking PoC", (svc, req, resp, cap) ->
                SwingUtilities.invokeLater(() -> new opensuite.clickjack.ClickjackWindow(ctx, svc, req).setVisible(true)));
        ctx.registerSink("content discovery", (svc, req, resp, cap) ->
                SwingUtilities.invokeLater(() -> new opensuite.discovery.DiscoveryWindow(ctx, svc).setVisible(true)));
        ctx.registerSink("session macro", (svc, req, resp, cap) ->
                ctx.sessions().recordToMacro(svc, req));
    }
}
