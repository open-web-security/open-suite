package osertsuite.intruder;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.ui.Ui;

/** The Payloads panel's labels are whole in the font in use. */
public final class PayloadLabelsTest {
    public void run() {
        Harness.suite("intruder payload labels");
        Harness.test("the label column is at least as wide as its longest label", () -> {
            int need = Ui.widest(Ui.PLAIN, "Payload position:", "Payload type:", "Payload count:", "Request count:");
            Expect.isTrue(PayloadsPanel.LABEL_WIDTH >= need, "column " + PayloadsPanel.LABEL_WIDTH + " for labels needing " + need);
        });
    }
}
