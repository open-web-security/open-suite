package osertsuite.intruder.sqli;

/** How a probe shows that a value reaches a database query. */
public enum Technique {
    /** A broken statement makes the database complain in its answer. */
    ERROR,
    /** A true and a false variant of one test, which should be answered differently. */
    BOOLEAN,
    /** A delay the answer should show. */
    TIME
}
