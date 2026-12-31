package osertsuite.intruder.sqli;

import java.util.regex.Pattern;

/** Text in an answer that names a database, with the words to say it in. */
public record ErrorSignature(String label, Pattern pattern) { }
