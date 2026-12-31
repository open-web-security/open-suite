package osertsuite.script.api;

/**
 * A finding a scan check returns. Immutable: each {@code with}-style method
 * gives a changed copy. Only a title and a severity are needed; the rest has
 * a sensible default.
 */
public final class Issue {

    /** How serious the finding is, most serious first. */
    public enum Severity { HIGH, MEDIUM, LOW, INFORMATION }

    /** How sure the check is that the finding is real. */
    public enum Confidence { CERTAIN, FIRM, TENTATIVE }

    /** How widely the same finding is collapsed: once per site, per path, or per path and parameter. */
    public enum Dedupe { SITE, PATH, PARAM }

    private final String title, detail, remediation, evidence, param;
    private final Severity severity;
    private final Confidence confidence;
    private final Dedupe dedupe;

    private Issue(String title, Severity severity, Confidence confidence, Dedupe dedupe,
                  String detail, String remediation, String evidence, String param) {
        this.title = title;
        this.severity = severity;
        this.confidence = confidence;
        this.dedupe = dedupe;
        this.detail = detail;
        this.remediation = remediation;
        this.evidence = evidence;
        this.param = param;
    }

    /** A finding with this title and severity, FIRM and deduplicated per path until changed. */
    public static Issue of(String title, Severity severity) {
        if (title == null || title.isBlank()) throw new IllegalArgumentException("an issue needs a title");
        if (severity == null) throw new IllegalArgumentException("an issue needs a severity");
        return new Issue(title.strip(), severity, Confidence.FIRM, Dedupe.PATH, "", "", "", null);
    }

    public Issue confidence(Confidence c) { return new Issue(title, severity, c == null ? confidence : c, dedupe, detail, remediation, evidence, param); }
    public Issue dedupe(Dedupe d)         { return new Issue(title, severity, confidence, d == null ? dedupe : d, detail, remediation, evidence, param); }
    public Issue detail(String s)         { return new Issue(title, severity, confidence, dedupe, s == null ? "" : s, remediation, evidence, param); }
    public Issue remediation(String s)    { return new Issue(title, severity, confidence, dedupe, detail, s == null ? "" : s, evidence, param); }
    public Issue evidence(String s)       { return new Issue(title, severity, confidence, dedupe, detail, remediation, s == null ? "" : s, param); }
    public Issue param(String s)          { return new Issue(title, severity, confidence, dedupe, detail, remediation, evidence, s); }

    public String title()           { return title; }
    public Severity severity()      { return severity; }
    public Confidence confidence()  { return confidence; }
    public Dedupe dedupe()          { return dedupe; }
    public String detail()          { return detail; }
    public String remediation()     { return remediation; }
    public String evidence()        { return evidence; }
    /** The name of the insertion point the finding is about, or null. */
    public String param()           { return param; }
}
