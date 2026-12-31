package osertsuite.core;

/** Text written into a page: the one escape the reports, advisories and proof-of-concept pages share. */
public final class Escapes {

    private Escapes() {}

    /** {@code s} as HTML text or a quoted attribute value; null is empty. */
    public static String html(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
