package osertsuite.ui;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.awt.Color;

/** The accent colour a user chooses in Settings, and the shades taken from it. */
public final class AccentColourTest {

    public void run() {
        Harness.suite("accent colour");

        Harness.test("with nothing chosen, the accent is the default blue", () -> {
            System.clearProperty("osertsuite.accent");
            Theme.useAccent(null);
            Expect.equal(Theme.hex(Theme.ACCENT), "#26639C", "the default accent");
            Expect.equal(Theme.ON_ACCENT, Color.WHITE, "white text on the default accent");
        });

        Harness.test("a chosen accent and its shades are applied", () -> {
            Color green = new Color(0x2E, 0x9E, 0x5B);
            Theme.useAccent(green);
            Expect.equal(Theme.ACCENT, green, "the chosen accent");
            Expect.isTrue(Theme.luminance(Theme.ACCENT_DARK) < Theme.luminance(green), "the pressed shade is darker");
            Expect.isTrue(Theme.luminance(Theme.ACCENT_BRIGHT) > Theme.luminance(green), "the pill line is lighter");
            Theme.useAccent(null);
        });

        Harness.test("a pale accent gets dark text so buttons stay readable", () -> {
            Theme.useAccent(new Color(0xFF, 0xE0, 0x66));
            Expect.isTrue(Theme.luminance(Theme.ON_ACCENT) < 0.1, "dark text on a pale yellow");
            Theme.useAccent(null);
        });

        Harness.test("only #RRGGBB is accepted as a saved accent", () -> {
            Expect.equal(Theme.parseAccent("#7A4FC9"), new Color(0x7A, 0x4F, 0xC9), "with a hash");
            Expect.equal(Theme.parseAccent("7a4fc9"), new Color(0x7A, 0x4F, 0xC9), "without one");
            Expect.isTrue(Theme.parseAccent("purple") == null, "a name is ignored");
            Expect.isTrue(Theme.parseAccent("#12345") == null, "a short value is ignored");
            Expect.isTrue(Theme.parseAccent(null) == null, "nothing saved");
        });

        Harness.test("the accent set at launch is the one saved", () -> {
            System.setProperty("osertsuite.accent", "#7A4FC9");
            try {
                Theme.configure(false);
                Expect.equal(Theme.hex(Theme.ACCENT), "#7A4FC9", "the saved accent after configure");
            } finally {
                System.clearProperty("osertsuite.accent");
                Theme.configure(false);
            }
        });
    }
}
