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
    }
}
