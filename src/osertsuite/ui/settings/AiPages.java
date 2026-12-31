package osertsuite.ui.settings;


import osertsuite.i18n.I18n;
import osertsuite.core.Settings;
import osertsuite.core.SuiteContext;
import osertsuite.mcp.McpService;
import osertsuite.ui.Sections;
import osertsuite.ui.Ui;

import javax.swing.*;

/** Settings > AI. */
public final class AiPages {
    private AiPages() {}

    public static SettingsPage ai(SuiteContext ctx) {
        Settings s = ctx.settings();
        SettingsPage p = new SettingsPage();
        JCheckBox run = SettingsPage.check(s, McpService.RUN, true, I18n.t("Run the MCP server for agents"));
        JTextField port = Ui.shortField(Integer.toString(s.getInt(McpService.PORT, McpService.DEFAULT_PORT)));
        JLabel status = Sections.caption(mcpStatus(ctx.mcp().status()));
        Runnable show = () -> SwingUtilities.invokeLater(() -> status.setText(mcpStatus(ctx.mcp().status())));
        ctx.mcp().addListener(show);
        // The port is taken when it is a port: 1 to 65535. Anything else is put back as it was.
        Runnable takePort = () -> {
            try {
                int n = Integer.parseInt(port.getText().strip());
                if (n >= 1 && n <= 65535) { s.setInt(McpService.PORT, n); return; }
            } catch (NumberFormatException ignored) { }
            port.setText(Integer.toString(s.getInt(McpService.PORT, McpService.DEFAULT_PORT)));
        };
        port.addActionListener(e -> takePort.run());
        port.addFocusListener(new java.awt.event.FocusAdapter() {
            @Override public void focusLost(java.awt.event.FocusEvent e) { takePort.run(); }
        });
        p.block(I18n.t("MCP server"), SettingsPage.Kind.USER,
                I18n.t("Lets AI tools on this computer, such as Claude Code and Codex, use OSERT Suite's tools as agents. Agents and their "
                        + "tokens are added in the Agents tool. The server listens on 127.0.0.1 only, and only while there is an agent to serve."),
                () -> { s.setBool(McpService.RUN, true); s.setInt(McpService.PORT, McpService.DEFAULT_PORT); run.setSelected(true);
                        port.setText(Integer.toString(McpService.DEFAULT_PORT)); },
                run,
                Sections.gap(4),
                SettingsPage.line(22, Ui.label(I18n.t("Port:")), 8, port),
                Sections.gap(4),
                SettingsPage.line(22, Ui.label(I18n.t("Status:")), 8, status));
        return p;
    }

    /** The MCP server's status, as the settings page shows it. */
    private static String mcpStatus(String status) {
        String prefix = "Could not start: ";
        if (status.startsWith(prefix)) return osertsuite.i18n.I18n.t("Could not start: {0}", status.substring(prefix.length()));
        return osertsuite.i18n.I18n.t(status);
    }
}
