package osertsuite.collaborator;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/**
 * Pins the Collaborator payload controls.
 *
 * <p>"Payloads to generate" was read into a field the copy action could not
 * see, so asking for several produced one. "Include Collaborator server
 * location" was likewise ignored and the full hostname was always copied.
 */
public final class CollaboratorPayloadTest {

    private static boolean exportOpen(CollaboratorTool tool) {
        for (java.awt.Component c : tool.rowMenu().getComponents())
            if (c instanceof javax.swing.JMenuItem mi && mi.getText().equals("Export as .eml")) return mi.isEnabled();
        throw new AssertionError("no Export as .eml item");
    }

    public void run() {
        Harness.suite("collaborator payloads");

        Harness.test("the unique label is taken without the server location", () -> {
            Expect.equal(CollaboratorTool.uniquePrefix("abc123def.oast.example.com"),
                    "abc123def", "only the nonce label is kept");
            Expect.equal(CollaboratorTool.uniquePrefix("nodots"), "nodots",
                    "a hostname with no server part is left alone");
            Expect.equal(CollaboratorTool.uniquePrefix(null), "", "a missing hostname is empty");
        });

        Harness.test("Export as .eml on the row menu is open for one SMTP interaction with an email, and only then", () -> {
            try {
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    CollaboratorTool tool = new CollaboratorTool();
                    tool.init(new osertsuite.core.SuiteContext());
                    tool.tabs();
                    osertsuite.oast.Interaction mail = new osertsuite.oast.Interaction("smtp", "abc.oast.example", "192.0.2.7", "",
                            "EHLO x\r\nDATA\r\nSubject: hi\r\n\r\nbody\r\n.\r\n", "", "");
                    osertsuite.oast.Interaction dns = new osertsuite.oast.Interaction("dns", "def.oast.example", "192.0.2.8", "", "query", "", "");
                    tool.addInteractions(java.util.List.of(mail, dns));
                    javax.swing.JTable t = tool.table();
                    Expect.isFalse(exportOpen(tool), "nothing selected");
                    for (int r = 0; r < t.getRowCount(); r++) {
                        t.setRowSelectionInterval(r, r);
                        String type = String.valueOf(t.getValueAt(r, 2));
                        Expect.equal(exportOpen(tool), type.equalsIgnoreCase("smtp"), "one row of type " + type);
                    }
                    t.setRowSelectionInterval(0, 1);
                    Expect.isFalse(exportOpen(tool), "two rows selected");
                });
            } catch (Exception e) { throw new AssertionError(e); }
        });

        Harness.test("the first click of Copy to clipboard says that it is registering, copies by itself when that is done, and says so; the next click copies another at once", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;   // there is no clipboard to copy to
            com.sun.net.httpserver.HttpServer srv;
            try { srv = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0); }
            catch (Exception e) { throw new AssertionError(e); }
            srv.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
            srv.createContext("/register", ex -> {
                try { Thread.sleep(700); } catch (InterruptedException ignored) {}   // a server that takes its time
                byte[] b = "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, b.length); ex.getResponseBody().write(b); ex.close();
            });
            srv.createContext("/poll", ex -> {
                byte[] b = "{\"data\":[]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, b.length); ex.getResponseBody().write(b); ex.close();
            });
            srv.start();
            osertsuite.core.SuiteContext ctx = new osertsuite.core.SuiteContext();
            try {
                ctx.settings().set(osertsuite.oast.Collaborator.SERVER_KEY, "http://127.0.0.1:" + srv.getAddress().getPort());
                CollaboratorTool[] made = new CollaboratorTool[1];
                String before = "on the clipboard before " + System.nanoTime();
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    CollaboratorTool tool = new CollaboratorTool();
                    tool.init(ctx);
                    tool.tabs();
                    made[0] = tool;
                    osertsuite.ui.SystemClipboard.copy(before);
                    tool.copyButton.doClick(0);
                    Expect.equal(tool.copyButton.getText(), "Registering...", "the button while it registers");
                    Expect.isFalse(tool.copyButton.isEnabled(), "and it cannot be clicked again meanwhile");
                    Expect.isTrue(tool.copyNote.getText().contains("Nothing is copied yet"), "the line says nothing is copied yet: " + tool.copyNote.getText());
                    Expect.equal(osertsuite.ui.SystemClipboard.text(), before, "the clipboard is as it was");
                });
                CollaboratorTool tool = made[0];
                long end = System.currentTimeMillis() + 10_000;
                String[] first = new String[1];
                while (System.currentTimeMillis() < end) {
                    Thread.sleep(100);
                    javax.swing.SwingUtilities.invokeAndWait(() -> { if (tool.copyButton.isEnabled()) first[0] = osertsuite.ui.SystemClipboard.text(); });
                    if (first[0] != null) break;
                }
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    Expect.equal(tool.copyButton.getText(), "Copy to clipboard", "the button afterwards");
                    Expect.equal(tool.copyNote.getText(), "Copied to clipboard", "the line after the copy");
                    Expect.isTrue(first[0] != null && first[0].matches("[a-v][0-9a-v]{19}[a-z0-9]{13}\\.127\\.0\\.0\\.1"), "a payload is on the clipboard: " + first[0]);
                    tool.copyButton.doClick(0);
                    String second = osertsuite.ui.SystemClipboard.text();
                    Expect.isTrue(second != null && !second.equals(first[0]) && second.startsWith(first[0].substring(0, 20)), "the next click copies another at once: " + second);
                    Expect.equal(tool.copyNote.getText(), "Copied to clipboard", "and says so");
                });
            } catch (Exception e) { throw new AssertionError(e); }
            finally { ctx.collaborator().stop(); srv.stop(0); }
        });
    }
}
