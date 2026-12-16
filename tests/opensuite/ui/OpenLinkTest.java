package opensuite.ui;

import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

/** What the suite will hand to the system to open when a link in a page is clicked. */
public final class OpenLinkTest {
    public void run() {
        Harness.suite("links opened in the browser");

        Harness.test("a web address is opened", () -> {
            Expect.isTrue(AboutDialog.isWebAddress("https://example.test/a?b=c"), "https");
            Expect.isTrue(AboutDialog.isWebAddress("http://example.test"), "http");
            Expect.isTrue(AboutDialog.isWebAddress("HTTPS://EXAMPLE.TEST/"), "any case");
        });

        Harness.test("a file, a share, a program or an option is not", () -> {
            for (String bad : new String[] { "file:///etc/passwd", "file://attacker/share/x.exe", "\\\\attacker\\share\\x.exe",
                    "smb://attacker/share", "javascript:alert(1)", "ms-msdt:/id", "jar:file:///tmp/x.jar!/", "mailto:a@b.test",
                    "--help", "-o", "", " ", "httpx://a", "http:/a", "http//a" })
                Expect.isTrue(!AboutDialog.isWebAddress(bad), "refused: " + bad);
            Expect.isTrue(!AboutDialog.isWebAddress(null), "refused: null");
        });
    }
}
