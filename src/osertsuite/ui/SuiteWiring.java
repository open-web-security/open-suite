package osertsuite.ui;

import osertsuite.core.ProjectOptions;
import osertsuite.core.SuiteContext;

/**
 * What the suite does with its settings that no window is needed for: the
 * memory caps of the audit traffic and the WebSocket frames, and the
 * connection timeouts. Started with a window or without one, they follow the
 * settings, including those a restored project brings.
 */
final class SuiteWiring {
    private SuiteWiring() {}

    static void bind(SuiteContext ctx) {
        Advisory.bind(ctx.settings());
        ctx.store().setAuditCapBytes(ProjectOptions.auditMemoryBytes(ctx.settings()));
        ctx.wsStore().setCapBytes(ProjectOptions.wsMemoryBytes(ctx.settings()));
        // New connections take their timeouts from the Timeouts setting.
        Runnable timeouts = () -> osertsuite.core.HttpClient.setDefaultTimeouts(
                ctx.settings().getInt("timeout.connect", 120), ctx.settings().getInt("timeout.read", 120));
        timeouts.run();
        ctx.settings().addListener(key -> {
            if (key == null || key.startsWith("timeout.")) timeouts.run();
            if (key == null || ProjectOptions.AUDIT_MEMORY_MB.equals(key))
                ctx.store().setAuditCapBytes(ProjectOptions.auditMemoryBytes(ctx.settings()));
            if (key == null || ProjectOptions.WS_MEMORY_MB.equals(key))
                ctx.wsStore().setCapBytes(ProjectOptions.wsMemoryBytes(ctx.settings()));
        });
    }
}
