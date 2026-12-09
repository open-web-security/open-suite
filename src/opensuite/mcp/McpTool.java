package opensuite.mcp;

import opensuite.core.SuiteContext;
import opensuite.core.ToolModule;
import opensuite.ui.Ui;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

/** Built-in tab for starting and stopping the MCP server for this application instance. */
public final class McpTool implements ToolModule {
    private SuiteContext context;
    private McpServer server;

    @Override public String name() { return "MCP"; }
    @Override public void init(SuiteContext context) { this.context = context; }

    @Override public Tab[] tabs() {
        var panel = new JPanel(new BorderLayout());
        panel.setBorder(Ui.pad(16, 16, 16, 16));
        var status = new JLabel("Stopped");
        var endpoint = new JTextField(30);
        endpoint.setEditable(false);
        var port = new JSpinner(new SpinnerNumberModel(9877, 1024, 65535, 1));
        var toggle = new JButton("Start");
        var copy = new JButton("Copy access token");
        copy.setEnabled(false);
        var lastCall = new JLabel("Last tool call: none");
        var exposedTools = new JTextArea(String.join("\n", McpServer.toolSummaries()), 12, 42);
        exposedTools.setEditable(false);
        exposedTools.setLineWrap(false);
        exposedTools.setCaretPosition(0);
        var controls = new JPanel(new FlowLayout(FlowLayout.LEADING));
        controls.add(new JLabel("Port"));
        controls.add(port);
        controls.add(toggle);
        controls.add(copy);
        panel.add(Ui.vbox(new JLabel("Read traffic and findings, and open Repeater drafts from a local MCP client."),
                controls, status, endpoint, lastCall,
                new JLabel("Tools shared with the MCP client (read-only or local changes):")), BorderLayout.NORTH);
        panel.add(new JScrollPane(exposedTools), BorderLayout.CENTER);

        toggle.addActionListener(event -> {
            if (server == null) {
                try {
                    server = new McpServer(context, (Integer) port.getValue());
                    server.setToolCallListener((tool, allowed) -> SwingUtilities.invokeLater(() -> lastCall.setText(
                            "Last tool call: " + tool + (allowed ? " (allowed)" : " (denied)") + " at "
                                    + LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")))));
                    server.setToolCallAuthorizer(tool -> confirmLocalChange(panel, tool));
                } catch (IOException e) {
                    status.setText("Could not start: " + e.getMessage());
                    return;
                }
            } else {
                shutdown();
            }
            boolean running = server != null;
            status.setText(running ? "Running" : "Stopped");
            endpoint.setText(running ? server.endpoint() : "");
            toggle.setText(running ? "Stop" : "Start");
            copy.setEnabled(running);
            port.setEnabled(!running);
        });
        copy.addActionListener(event -> Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(server.token()), null));
        return new Tab[]{new Tab("MCP", panel)};
    }

    private static boolean confirmLocalChange(JPanel parent, String tool) {
        var answer = new java.util.concurrent.atomic.AtomicInteger(1);
        Runnable prompt = () -> answer.set(JOptionPane.showOptionDialog(parent,
                "The MCP client requests " + tool + ". This will change local Open Suite state. Allow it?",
                "Confirm MCP action", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE,
                null, new Object[]{"Allow", "Deny"}, "Deny"));
        try {
            if (SwingUtilities.isEventDispatchThread()) prompt.run();
            else SwingUtilities.invokeAndWait(prompt);
        } catch (Exception e) {
            return false;
        }
        return answer.get() == 0;
    }

    @Override public void shutdown() {
        if (server == null) return;
        server.close();
        server = null;
    }
}
