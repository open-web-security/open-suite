package osertsuite.sequencer;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/**
 * The form-field scan that fills the Sequencer's "Form field" chooser runs on
 * the EDT whenever a request is sent to the Sequencer, over the response body.
 * A hostile body must not be able to stall it.
 */
public final class FormFieldScanTest {

    public void run() {
        Harness.suite("sequencer form-field scan");

        Harness.test("form fields are found in an ordinary page", () -> {
            java.util.List<String> f = SequencerTool.formFields("<form><input type=hidden name=csrf value=\"abc123\"></form>");
            Expect.equal(f.size(), 1, "the input is found");
            Expect.equal(f.get(0), "csrf=abc123", "its name and value");
        });

        Harness.test("quoting styles and attribute order are handled", () -> {
            java.util.List<String> f = SequencerTool.formFields(
                "<INPUT value='b' name='x'><input name=y value=2><input name=\"z\"><input value=q><inputs name=w>");
            Expect.equal(f.toString(), "[x=b, y=2, z=]", "named inputs only");
        });

        Harness.test("a body of unclosed <input tags is scanned quickly", () -> {
            // 280 KB, well under the 1 MB a response may be: 40000 "<input " with no '>' and no name.
            String body = "<input ".repeat(40_000);
            long[] took = { -1 };
            Thread t = new Thread(() -> {
                long start = System.nanoTime();
                SequencerTool.formFields(body);
                took[0] = (System.nanoTime() - start) / 1_000_000;
            }, "form-field-scan");
            t.setDaemon(true);
            t.start();
            try { t.join(3_000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            Expect.isFalse(t.isAlive(), "the scan of a 280 KB body finishes within 3 s (it would freeze the EDT)");
        });
    }
}
