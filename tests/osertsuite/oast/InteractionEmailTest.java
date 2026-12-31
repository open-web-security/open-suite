package osertsuite.oast;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/** The email an SMTP interaction carried, as the file a mail client opens. */
public final class InteractionEmailTest {

    private static Interaction smtp(String conversation) {
        return new Interaction("smtp", "abc.oast.example", "192.0.2.7", "", conversation, "", "");
    }

    public void run() {
        Harness.suite("collaborator email");

        Harness.test("the message is what follows DATA up to the lone dot, as an eml", () -> {
            String c = "EHLO mail.target.test\r\nMAIL FROM:<a@target.test>\r\nRCPT TO:<x@abc.oast.example>\r\nDATA\r\n"
                    + "From: a@target.test\r\nSubject: hi\r\n\r\nbody\r\n.\r\nQUIT\r\n";
            Expect.equal(smtp(c).email(), "From: a@target.test\r\nSubject: hi\r\n\r\nbody\r\n", "the message only");
        });

        Harness.test("a go-ahead line, bare newlines and dot-stuffing are dealt with", () -> {
            String c = "data\n354 Start mail input\nSubject: dots\n\n..hidden line\n...three\n.\n";
            Expect.equal(smtp(c).email(), "Subject: dots\r\n\r\n.hidden line\r\n..three\r\n", "unstuffed, without the 354 line");
        });

        Harness.test("no message when it is not SMTP, there is no DATA, or the message is empty", () -> {
            Expect.isNull(new Interaction("http", "h", "1.1.1.1", "", "DATA\r\nx\r\n.\r\n", "", "").email(), "http");
            Expect.isNull(smtp("EHLO x\r\nQUIT\r\n").email(), "no DATA");
            Expect.isNull(smtp("DATA\r\n.\r\n").email(), "empty");
        });
    }
}
