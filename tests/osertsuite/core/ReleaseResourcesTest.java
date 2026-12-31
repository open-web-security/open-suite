package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.nio.file.Files;
import java.nio.file.Path;

/** The packaged build carries every resource the development build copies beside the classes. */
public final class ReleaseResourcesTest {

    public void run() {
        Harness.suite("release resources");

        Harness.test("every file copy of build.sh into build/ is in release.sh too", () -> {
            try {
                String release = Files.readString(Path.of("release.sh"));
                int copies = 0;
                for (String line : Files.readAllLines(Path.of("build.sh"))) {
                    String l = line.strip();
                    if (!l.startsWith("cp src/") || !l.contains(" build/")) continue;
                    copies++;
                    // The development build may add "2>/dev/null || true"; the command itself must match.
                    String command = l.replace(" 2>/dev/null || true", "");
                    Expect.isTrue(release.contains(command), "release.sh copies what build.sh copies: " + command);
                }
                Expect.isTrue(copies >= 3, "the copies were found in build.sh: " + copies);
            } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        });

        Harness.test("the app icon's logo has no mask, so the Mac icon made from it is sharp", () -> {
            try {
                String svg = Files.readString(Path.of("icon/osertsuite.svg"));
                // The Mac build has macOS draw this file at 1024px. A mask is drawn far smaller there and
                // scaled up, which blurs whatever is masked.
                Expect.isFalse(svg.contains("<mask") || svg.contains("mask="), "no mask");
                Expect.isTrue(Files.readString(Path.of("package-macos.sh")).contains("icon/osertsuite.svg"), "it is the file the Mac build draws");
            } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        });
    }
}
