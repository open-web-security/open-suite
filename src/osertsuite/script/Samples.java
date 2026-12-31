package osertsuite.script;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** The sample custom actions offered by "Add samples", by name, in the order they are listed. */
public final class Samples {

    private Samples() {}

    private static final String SIGNATURE = "// void action(HttpRequestResponse requestResponse, Utilities utilities)\n";

    public static final Map<String, String> CUSTOM_ACTIONS;
    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Log status code", SIGNATURE
                + "// Shows the status code of the response.\n"
                + "if (requestResponse.hasResponse()) utilities.log(\"Status: \" + requestResponse.response().statusCode());\n"
                + "else utilities.log(\"No response yet\");\n");
        m.put("Copy response body", SIGNATURE
                + "// Puts the response body on the clipboard.\n"
                + "if (requestResponse.hasResponse()) {\n"
                + "    utilities.clipboard(requestResponse.response().bodyText());\n"
                + "    utilities.log(\"Copied \" + requestResponse.response().body().length + \" bytes\");\n"
                + "} else {\n"
                + "    utilities.log(\"No response yet\");\n"
                + "}\n");
        m.put("Set a header", SIGNATURE
                + "// Sets X-Custom on the request being edited. Nothing is sent until you send it.\n"
                + "requestResponse.setRequest(requestResponse.request().withHeader(\"X-Custom\", \"1\"));\n");
        m.put("Re-sign request (HMAC)", SIGNATURE
                + "// Re-sign the request: X-Timestamp, and X-Signature = hex(HMAC-SHA256(key, timestamp + body)).\n"
                + "// The key below is stored in this file in plain text.\n"
                + "byte[] key = utilities.bytes(\"change-me\");\n"
                + "String ts = String.valueOf(System.currentTimeMillis() / 1000);\n"
                + "HttpRequest r = requestResponse.request().withHeader(\"X-Timestamp\", ts);\n"
                + "r = r.withHeader(\"X-Signature\", utilities.hex(utilities.hmacSha256(key, utilities.concat(utilities.bytes(ts), r.body()))));\n"
                + "requestResponse.setRequest(r);\n"
                + "utilities.log(\"signed at \" + ts);\n");
        CUSTOM_ACTIONS = Collections.unmodifiableMap(m);
    }

    private static final String CHECK_SIGNATURE = "// List<Issue> check(HttpRequestResponse base, Utilities utilities, Http http)\n";

    /** The sample scan checks, by name; the first is the one a new check starts from. */
    public static final Map<String, String> SCAN_CHECKS;
    static {
        Map<String, String> m = new java.util.LinkedHashMap<>();
        m.put("Leaked AWS access key", CHECK_SIGNATURE
                + "// Reports a response that holds what looks like an AWS access key id.\n"
                + "if (!base.hasResponse()) return List.of();\n"
                + "String key = utilities.find(\"AKIA[0-9A-Z]{16}\", base.response().bodyText());\n"
                + "if (key == null) return List.of();\n"
                + "return List.of(Issue.of(\"AWS access key in a response\", Issue.Severity.HIGH)\n"
                + "        .detail(\"The response holds what looks like an AWS access key id.\")\n"
                + "        .remediation(\"Remove the key from the response, and rotate it.\")\n"
                + "        .evidence(key));\n");
        m.put("Backup copy of a page", CHECK_SIGNATURE
                + "// Sends one request during a scan, to the same server: asks for the page with \".bak\" added to its path,\n"
                + "// and reports it when the server hands over something other than the page itself.\n"
                + "if (!http.available()) return List.of();   // live traffic and the history: nothing can be sent\n"
                + "if (!base.hasResponse() || base.response().statusCode() != 200 || !base.request().method().equals(\"GET\")\n"
                + "        || base.request().path().endsWith(\"/\") || !\"HTML\".equals(base.response().mimeType())) return List.of();\n"
                + "String path = base.request().path() + \".bak\";\n"
                + "HttpRequestResponse copy = http.send(base.request().withPath(path));\n"
                + "if (!copy.hasResponse() || copy.response().statusCode() != 200) return List.of();\n"
                + "if (copy.response().bodyText().equals(base.response().bodyText())) return List.of();   // the server answers the same to anything\n"
                + "return List.of(Issue.of(\"Backup copy of a page\", Issue.Severity.MEDIUM)\n"
                + "        .detail(\"The server answered 200 for \" + path + \", a backup copy of a page it serves.\")\n"
                + "        .remediation(\"Remove backup copies from the web root.\")\n"
                + "        .evidence(path));\n");
        SCAN_CHECKS = Collections.unmodifiableMap(m);
    }
}
