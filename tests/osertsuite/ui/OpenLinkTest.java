package osertsuite.ui;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.ArrayList;
import java.util.List;

/** What the suite will hand to the system to open when a link in a page is clicked, and what it says when it will not. */
public final class OpenLinkTest {
    public void run() {
        Harness.suite("links opened in the browser");

        Harness.test("a web address is opened, in any case, with a port, an address, a query and a fragment", () -> {
            for (String good : new String[] { "https://example.test/a?b=c", "http://example.test", "HTTPS://EXAMPLE.TEST/", "http://127.0.0.1:1337/v0.1/",
                    "http://[::1]:8080/x", "https://a.b-c.test/p?q=1&r=%20#frag", "http://example.test:65535/", "https://xn--mnchen-3ya.example/", "http://my_host.test:8080/", "http://example.test/a|b{c}^d`e", "http://example.test/ü/a?q=ü&r=%41#f", "http://example.test/?mail=a@b.test", "http://example.test/#@x",
                    "http://[2001:db8::1]/", "http://example.test/[x]", "http://example.test/100%", "http://example.test/\u00a0x", "  https://example.test/  ", "http://example.test/\r\n", "\thttp://example.test/\t" })
                Expect.isTrue(AboutDialog.isWebAddress(good), "opened: " + good);
            Expect.equal(WebLinks.checked("  https://example.test/ "), "https://example.test/", "the address opened is the trimmed one");
        });

        Harness.test("a file, a share, a program or an option is not", () -> {
            for (String bad : new String[] { "file:///etc/passwd", "file://attacker/share/x.exe", "FILE:///C:/Windows/System32/calc.exe", "\\\\attacker\\share\\x.exe",
                    "smb://attacker/share", "javascript:alert(1)", "ms-msdt:/id", "jar:file:///tmp/x.jar!/", "mailto:a@b.test", "ftp://example.test/x",
                    "data:text/html,<script>1</script>", "view-source:http://example.test/", "--help", "-o", "", " ", "httpx://a", "http:/a", "http//a", "http://", "https://",
                    "http:///path", "http://:80/", "//example.test/x", "example.test", "/etc/passwd" })
                Expect.isTrue(!AboutDialog.isWebAddress(bad), "refused: " + bad);
            Expect.isTrue(!AboutDialog.isWebAddress(null), "refused: null");
        });

        Harness.test("an address that a browser reads otherwise than a check of its front does is refused", () -> {
            for (String bad : new String[] { "http://trusted.example@evil.example/", "https://user:pass@example.test/", "http://example.test\\@evil.example/",
                    "http://exa mple.test/", "http://example.test/a b", "http://example.test/\nSet-Cookie: x",
                    "http://example.test/\u007f", "http://example.test:99999/", "http://münchen.example/", "http://exa\u200bmple.test/", "http://example.test/a\u0000b",
                    "http://[fe80::1%25eth0]/", "http://[fe80::1%eth0]/", "http://[::1", "http://[::1]x/", "http://[zz]/", "http://[::1]:99999/", "http://a:b/", "http://a.test:/",
                    "http://%41.test/", "http://example.test:8080:90/", "http://exa_mple.test@evil/", "HtTp://trusted@evil.example/" })
                Expect.isTrue(!AboutDialog.isWebAddress(bad), "refused: " + bad.replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t"));
        });

        Harness.test("what follows the host is written in ASCII as a browser would send it, and what was written is not lost", () -> {
            Expect.equal(WebLinks.checked("http://example.test/a|b{c}^d"), "http://example.test/a%7Cb%7Bc%7D%5Ed", "characters a URI does not take");
            Expect.equal(WebLinks.checked("http://example.test/\u00fc?q=\u00fc"), "http://example.test/%C3%BC?q=%C3%BC", "letters outside ASCII, as UTF-8");
            Expect.equal(WebLinks.checked("http://example.test/\uD83D\uDE00"), "http://example.test/%F0%9F%98%80", "a character outside the basic plane, as one");
            Expect.equal(WebLinks.checked("http://example.test/100%"), "http://example.test/100%25", "a percent sign on its own");
            Expect.equal(WebLinks.checked("http://example.test/%41%2f"), "http://example.test/%41%2f", "an escape is left as it was");
            Expect.equal(WebLinks.checked("http://example.test/a?b=c&d=e#f"), "http://example.test/a?b=c&d=e#f", "an ordinary address is not changed");
            Expect.equal(WebLinks.checked("http://example.test"), "http://example.test", "nor one with no path");
            Expect.equal(WebLinks.checked("HTTP://EXAMPLE.test/X"), "HTTP://EXAMPLE.test/X", "nor the case it was written in");
        });

        Harness.test("the dialog of a refused link names the address and says what to do about a host in other letters; a long one is cut", () -> {
            Expect.isTrue(WebLinks.refusalText("file:///etc/passwd").contains("file:///etc/passwd") && !WebLinks.refusalText("file:///x").contains("xn--"), "an ordinary refusal");
            Expect.isTrue(WebLinks.refusalText("http://m\u00fcnchen.example/").contains("xn--"), "a host in other letters");
            Expect.isTrue(WebLinks.refusalText("x".repeat(5000)).length() < 400, "a very long address is cut");
            Expect.isTrue(WebLinks.refusalText("<html><img src=file://x/y>").contains(" <html>"), "markup in it is shown as written");
        });

        Harness.test("a link that is not opened is said to the one who clicked, with its address, and nothing is started", () -> {
            List<String> told = new ArrayList<>();
            for (String bad : new String[] { "file:///etc/passwd", "--help", "http://trusted@evil.example/", "" }) WebLinks.open(bad, told::add);
            Expect.equal(told.toString(), "[file:///etc/passwd, --help, http://trusted@evil.example/, ]", "each refusal was told");
            List<String> none = new ArrayList<>();
            WebLinks.open(null, none::add);
            Expect.equal(none.toString(), "[null]", "a missing address is told, and does not throw");
        });

        Harness.test("when the desktop will not open an address, the system's own openers are asked, each with the address as its last word", () -> {
            String[][] linux = WebLinks.openers("https://example.test/", false), mac = WebLinks.openers("https://example.test/", true);
            Expect.equal(mac.length, 1, "one on a Mac");
            Expect.equal(mac[0][0], "/usr/bin/open", "the Mac's");
            Expect.isTrue(linux.length >= 2, "several elsewhere");
            for (String[] cmd : linux) Expect.equal(cmd[cmd.length - 1], "https://example.test/", "the address is the last word of " + cmd[0]);
        });

        Harness.test("the message of a link that was not opened builds, paints, and its two buttons do what they say", () -> {
            String url = "file:///etc/passwd";
            List<String> copied = new ArrayList<>();
            try {
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    for (String press : new String[] { WebLinks.COPY, WebLinks.CLOSE }) {
                        javax.swing.JOptionPane pane = WebLinks.refusalPane(url);
                        javax.swing.JDialog d = pane.createDialog(null, WebLinks.REFUSAL_TITLE);
                        d.setModal(false);
                        try {
                            Expect.isTrue(d.getWidth() > 200 && d.getHeight() > 80, "the dialog has a size: " + d.getSize());
                            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(d.getWidth(), d.getHeight(), java.awt.image.BufferedImage.TYPE_INT_RGB);
                            java.awt.Graphics2D g = img.createGraphics();
                            d.getContentPane().paint(g);
                            g.dispose();
                            List<javax.swing.JButton> buttons = new ArrayList<>();
                            collect(d.getContentPane(), buttons);
                            Expect.equal(buttons.stream().map(javax.swing.JButton::getText).toList().toString(), "[" + WebLinks.COPY + ", " + WebLinks.CLOSE + "]", "two buttons, Copy address first");
                            buttons.stream().filter(b -> press.equals(b.getText())).findFirst().orElseThrow().doClick();
                            Expect.equal(pane.getValue(), press, "the button pressed is the answer");
                            WebLinks.answered(pane.getValue(), url, copied::add);
                        } finally { d.dispose(); }
                    }
                });
            } catch (Exception e) { throw new RuntimeException(e); }
            Expect.equal(copied.toString(), "[" + url + "]", "Copy address gives the address once; Close gives nothing");
            WebLinks.answered(null, url, copied::add);
            WebLinks.answered(javax.swing.JOptionPane.UNINITIALIZED_VALUE, url, copied::add);
            Expect.equal(copied.size(), 1, "a dialog closed by its corner copies nothing");
        });
    }

    private static void collect(java.awt.Container root, List<javax.swing.JButton> into) {
        for (java.awt.Component c : root.getComponents()) {
            if (c instanceof javax.swing.JButton b) into.add(b);
            if (c instanceof java.awt.Container k) collect(k, into);
        }
    }
}
