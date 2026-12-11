package opensuite.core;

import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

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
    }
}
