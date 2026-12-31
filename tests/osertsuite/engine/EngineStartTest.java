package osertsuite.engine;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.ArrayList;
import java.util.List;

/** An engine that dies as it starts is noticed, though the watchdog above it lives on. */
public final class EngineStartTest {
    public void run() {
        Harness.suite("engine start");

        Harness.test("the watchdog with a running engine below it has an engine", () -> {
            if (osertsuite.core.Os.WINDOWS) return;
            Expect.isTrue(underWatchdog("sleep", "30"), "a live engine is seen");
        });

        Harness.test("the watchdog whose engine has ended has none, though its lifeline is still read", () -> {
            if (osertsuite.core.Os.WINDOWS) return;
            Expect.isTrue(!underWatchdog("false"), "only the shell's own cat is left");
        });
    }

    /** Start the real watchdog over a stand-in engine, and ask whether an engine is below it. */
    private static boolean underWatchdog(String... engine) {
        List<String> cmd = new ArrayList<>(List.of("/bin/sh", "-c", ZapEngine.WATCHDOG, "osertsuite-engine-watchdog"));
        cmd.addAll(List.of(engine));
        Process p = null;
        try {
            p = new ProcessBuilder(cmd).redirectInput(ProcessBuilder.Redirect.PIPE)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            p.getOutputStream().write("testkey\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            p.getOutputStream().flush();
            Thread.sleep(1500);
            Expect.isTrue(p.isAlive(), "the watchdog itself is still running");
            return ZapEngine.engineUnder(p.toHandle());
        } catch (Exception e) {
            throw new RuntimeException(e);
        } finally {
            if (p != null) {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
                p.destroyForcibly();
            }
        }
    }
}
