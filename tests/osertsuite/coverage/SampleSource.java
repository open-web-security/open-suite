package osertsuite.coverage;

/** Read by {@link SourceMethodsTest}, which knows these lines by number: add nothing above the end. */
class SampleSource {
    static final Runnable FIELD = () ->
            System.out.println("field");

    Object read(int n) {
        Object o = new Object() {
            @Override public String toString() {
                return "in read";
            }
        };
        Runnable r = () ->
                System.out.println(n);
        r.run();
        return o;
    }

    String read(String s) {
        Runnable r = () ->
                System.out.println(s);
        r.run();
        return s;
    }

    static class Inner {
        int one() {
            return 1;
        }
    }

    int after = "after".length();
}
