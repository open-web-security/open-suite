package osertsuite.mcp;


import osertsuite.i18n.I18n;
import osertsuite.core.SuiteContext;

import javax.swing.*;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runs the MCP server as the settings and the agents say: on 127.0.0.1 only, while "Run the MCP server for agents" is ticked and
 * there is at least one agent to serve. A call that would change something in OSERT Suite is asked about first, in a window the
 * person answers; with no one to ask, it is refused.
 */
public final class McpService {
    /** Settings > AI > MCP server: whether the server runs while there is an agent. */
    public static final String RUN = "mcp.run";
    public static final String PORT = "mcp.port";
    public static final int DEFAULT_PORT = 9877;

    private final SuiteContext ctx;
    private final Agents agents;
    private McpServer server;
    private volatile String problem = "";
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    public McpService(SuiteContext ctx) {
        this.ctx = ctx;
        this.agents = new Agents(ctx.settings());
        ctx.settings().addListener(key -> { if (key == null || key.equals(RUN) || key.equals(PORT)) sync(); });
        agents.addListener(this::sync);
    }

    public Agents agents() { return agents; }

    /** Told when the server starts or stops. */
    public void addListener(Runnable r) { listeners.add(r); }

    /** Whether the server is listening. */
    public synchronized boolean running() { return server != null; }

    /** "Running", "Stopped", or why it could not start. */
    public synchronized String status() {
        if (server != null) return "Running";
        return problem.isEmpty() ? "Stopped" : "Could not start: " + problem;
    }

    /** The address clients connect to, as the settings have it. */
    public String endpoint() {
        McpServer s;
        synchronized (this) { s = server; }
        return s != null ? s.endpoint() : "http://127.0.0.1:" + port() + "/mcp";
    }

    private int port() {
        int p = ctx.settings().getInt(PORT, DEFAULT_PORT);
        // 0 asks the system for a free port; the settings page offers 1 to 65535 only.
        return p < 0 || p > 65535 ? DEFAULT_PORT : p;
    }

    /** Start, stop or move the server so that it is as the settings and the agents say. */
    public void sync() {
        synchronized (this) {
            boolean want = ctx.settings().getBool(RUN, true) && !agents.isEmpty();
            int port = port();
            if (server != null && (!want || server.port() != port)) {
                server.close();
                server = null;
            }
            problem = "";
            if (want && server == null) {
                try {
                    server = new McpServer(ctx, port, agents);
                    server.setToolCallAuthorizer((agent, tool, detail) -> askFirst(agent, tool, detail));
                    ctx.alert("mcp", "the MCP server is listening on " + server.endpoint());
                } catch (IOException | RuntimeException e) {
                    problem = String.valueOf(e.getMessage());
                    ctx.alert("mcp", "the MCP server could not listen on 127.0.0.1:" + port + ": " + e.getMessage());
                }
            }
        }
        for (Runnable r : listeners) r.run();
    }

    public synchronized void close() {
        if (server != null) server.close();
        server = null;
    }

    /**
     * The words of the question, one line each. The agent writes the request it asks to send, so every line is set to show as written:
     * a line that began with markup would otherwise be drawn as a page, which could load an address before anyone answers.
     */
    static String question(String agent, String tool, String detail) {
        String text = agent + " asks to use " + tool + (McpServer.sends(tool) || detail.startsWith(McpServer.SENT_AT_ONCE) ? ", which sends a request to a server.\n"
                : ", which changes something in OSERT Suite.\n") + (detail.isEmpty() ? "" : "\n" + detail + "\n") + McpServer.description(tool);
        StringBuilder out = new StringBuilder();
        for (String line : text.split("\r\n|\r|\n", -1)) {
            if (out.length() > 0) out.append('\n');
            out.append(osertsuite.ui.Untrusted.text(line));
        }
        return out.toString();
    }

    /** Ask the person whether an agent may make a change; no if they say no, close the window, or cannot be asked. */
    static boolean askFirst(String agent, String tool, String detail) {
        if (java.awt.GraphicsEnvironment.isHeadless()) return false;
        AtomicInteger answer = new AtomicInteger(1);
        Runnable ask = () -> {
            String[] choices = { "Deny", "Allow" };
            // The request an agent wrote can be long: it is shown in a scrolling text area, which draws text as written and never as markup.
            JTextArea shown = new JTextArea(question(agent, tool, detail), 12, 72);
            shown.setEditable(false);
            shown.setLineWrap(true);
            shown.setCaretPosition(0);
            int chosen = JOptionPane.showOptionDialog(null, new JScrollPane(shown),
                    I18n.t("Agent request"), JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, choices, choices[0]);
            answer.set(chosen == 1 ? 0 : 1);
        };
        try {
            if (SwingUtilities.isEventDispatchThread()) ask.run(); else SwingUtilities.invokeAndWait(ask);
        } catch (Exception e) {
            return false;
        }
        return answer.get() == 0;
    }
}
