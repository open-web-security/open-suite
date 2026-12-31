package osertsuite.testkit;

/** Test cases whose body may throw a checked exception, which is passed on as a failure of the case. */
public final class Cases {
    private Cases() {}

    /** A test body that may throw what the code under test declares. */
    @FunctionalInterface
    public interface Body { void run() throws Exception; }

    public static void test(String name, Body body) {
        Harness.test(name, () -> {
            try { body.run(); }
            catch (RuntimeException | Error e) { throw e; }
            catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
